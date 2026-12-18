package   model;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import jakarta.persistence.Column;


@Entity
@Table(name ="PHONE")
public class Phone{

    @Id
    @SequenceGenerator(name = "phoneSeq", sequenceName = "ZSEQ_phone_ID", allocationSize = 1, initialValue = 1)
    @GeneratedValue(generator = "phoneSeq")
    
    @Column(name = "id", unique = true)
    private Long id;
    
    @Column(name = "number", unique = true)
    private String number;
    
    @Column(name = "type")
    private String type;
  
    @ManyToOne(fetch=FetchType.LAZY)
    @JoinColumn(name ="user_id", referencedColumnName="id")
    private User user;
    
      
    /** Jackson 3 would otherwise bind JSON through the convenience constructor. */
    @com.fasterxml.jackson.annotation.JsonCreator
    public Phone() {
    	
    }
    
    public Phone(String number, String type) {
    	this.number = number;
    	this.type = type;
    }
    
    public void setId(Long id) {
        this.id = id;
    } 
    public Long getId() {
        return id;
    }
    
    public String getNumber() {
        return number;
    }

    public void setNumber(String name) {
        this.number = name;
    }
    
    public String getType() {
        return type;
    }

    public void setType (String name) {
        this.type = name;
    }
    
    @com.fasterxml.jackson.annotation.JsonIgnore
    public User getUsr() {
		return user;
	}

	public void setUsr(User user) {
		this.user = user;
	}

	@Override
	public String toString() {
		return "Phone [id=" + id + ", number=" + number + ", type=" + type + "]";
	}
    

   
   
}